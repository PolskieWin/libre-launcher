package org.libre.launcher.game;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import static org.libre.launcher.Tools.dialogForceClose;
import static org.libre.launcher.game.platform.Platform.PLATFORM;
import static org.libre.launcher.prefs.LauncherPreferences.PREF_ENABLE_GYRO;
import static org.libre.launcher.prefs.LauncherPreferences.PREF_SUSTAINED_PERFORMANCE;
import static org.libre.launcher.prefs.LauncherPreferences.PREF_USE_ALTERNATE_SURFACE;
import static org.libre.launcher.prefs.LauncherPreferences.PREF_VIRTUAL_MOUSE_START;
import static org.libre.launcher.prefs.LauncherPreferences.PREF_ZINK_PREFER_SYSTEM_DRIVER;

import android.Manifest;
import android.app.Activity;
import androidx.appcompat.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewPropertyAnimator;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.drawerlayout.widget.DrawerLayout;

import com.kdt.LoggerView;

import android.view.Gravity;
import android.widget.FrameLayout;
import org.libre.launcher.telemetry.LibreTelemetry;
import org.libre.launcher.telemetry.TelemetryOverlayView;
import org.libre.launcher.telemetry.HibernateAfkManager;
import org.libre.launcher.BaseActivity;
import org.libre.launcher.CallbackBridge;
import org.libre.launcher.game.renderer.GameRenderer;
import org.libre.launcher.utils.KeycodeUtils;
import org.libre.launcher.Logger;
import org.libre.launcher.Tools;
import org.libre.launcher.authenticator.AuthGuard;
import org.libre.launcher.authenticator.accounts.Accounts;
import org.libre.launcher.input.ControlButtonMenuListener;
import org.libre.launcher.input.ControlData;
import org.libre.launcher.input.ControlDrawerData;
import org.libre.launcher.input.ControlJoystickData;
import org.libre.launcher.input.ControlLayout;
import org.libre.launcher.input.CustomControls;
import org.libre.launcher.input.EditorExitable;
import org.libre.launcher.input.keyboard.TouchCharInput;
import org.libre.launcher.input.mouse.GyroControl;
import org.libre.launcher.input.mouse.HotbarView;
import org.libre.launcher.instances.Instance;
import org.libre.launcher.instances.Instances;
import org.libre.launcher.utils.lifecycle.ContextExecutor;
import org.libre.launcher.game.platform.Platform;
import org.libre.launcher.game.platform.backend.DummyBackend;
import org.libre.launcher.game.platform.dialog.FileDialogBridge;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.prefs.QuickSettingSideDialog;
import org.libre.launcher.services.GameService;
import org.libre.launcher.services.ReplayBufferUi;
import org.libre.launcher.services.ScreenRecorderService;
import org.libre.launcher.tasks.AsyncAssetManager;
import org.libre.launcher.LiveResolutionManager;
import org.libre.launcher.utils.JREUtils;
import org.libre.launcher.utils.MCOptionUtils;
import org.libre.launcher.utils.PlayTimeTracker;
import org.libre.launcher.authenticator.accounts.Account;
import org.libre.launcher.game.renderer.impl.GLESRenderSpec;
import org.libre.launcher.utils.jre.GameRunner;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Objects;

import org.libre.launcher.R;

public class GameActivity extends BaseActivity implements ControlButtonMenuListener, EditorExitable, ServiceConnection {
    public static final String INTENT_LAUNCH_VERSION = "intent_version";
    public static final String INTENT_LAUNCH_CLASSPATH = "intent_classpath";
    private static final int MENU_INDEX_RECORD = 10;
    private static final int REQ_CODE_RECORDER_AUDIO_PERM = 4101;
    private static final int REQ_CODE_RECORDER_AUDIO_CAPTURE = 4102;
    private static final int PENDING_NONE = 0;
    private static final int PENDING_START_RECORDING = 1;
    private static final int PENDING_START_REPLAY = 2;

    private int mPendingRecorderAction = PENDING_NONE;
    private boolean mAudioPermissionDeclinedThisSession = false;

    public static TouchCharInput touchCharInput;
    private GameView launcherGLView;
    private static WeakReference<GameCursorView> weakCursor;
    private LoggerView loggerView;
    private DrawerLayout drawerLayout;
    private ListView navDrawer;
    private View mDrawerPullButton;
    private GyroControl mGyroControl = null;
    private ControlLayout mControlLayout;
    private HotbarView mHotbarView;
    private View mLoadingScreen;
    private GameRenderer mGameRenderer;
    private TelemetryOverlayView mTelemetryOverlayView;
    private HibernateAfkManager mHibernateAfkManager;
    private ReplayBufferUi mReplayBufferUi;
    private boolean mControlsInitialized = false;
    private String mActiveControlsPath = null;
    private boolean mControlsVisibleBeforeEditor = true;

    private final Handler mPlayTimeHandler = new Handler(Looper.getMainLooper());
    private final Runnable mPlayTimeFlushRunnable = new Runnable() {
        @Override
        public void run() {
            PlayTimeTracker.flushCurrentSession(GameActivity.this, instance != null ? instance.getKey() : null);
            mPlayTimeHandler.postDelayed(this, 60000);
        }
    };

    Instance instance;
    Account account;

    private ArrayList<String> gameActionMenuItems;
    private ArrayAdapter<String> gameActionArrayAdapter;
    private AdapterView.OnItemClickListener gameActionClickListener;
    public ArrayAdapter<String> ingameControlsEditorArrayAdapter;
    public AdapterView.OnItemClickListener ingameControlsEditorListener;
    private GameService.LocalBinder mServiceBinder;

    private QuickSettingSideDialog mQuickSettingSideDialog;

    public static int mForcedPanningHeight = 0;
    public static int mImeHeight = 0;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            System.loadLibrary("mojoexec");
        } catch (Throwable ignored) {}
        try {
            System.loadLibrary("freetype");
        } catch (Throwable ignored) {}
        try {
            System.loadLibrary("mojort");
        } catch (Throwable ignored) {}
        instance = Instances.loadSelectedInstance();
        account = Accounts.getCurrent();
        if(instance == null) {
            Toast.makeText(this, R.string.instance_dir_missing, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (!AuthGuard.isAccountValid(account)) {
            Toast.makeText(this, R.string.ms_auth_required_launch, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        mGameRenderer = new GameRenderer(instance.getLaunchRenderer());

        if (org.libre.launcher.game.renderer.def.Renderers.MOBILEGLUES_RENDERER.equals(mGameRenderer.getCurrentRenderer().tag())
                && org.libre.launcher.GpuRendererPicker.isMaliDevice()) {
            org.libre.launcher.GpuRendererPicker.applyMobileGluesMaliSafety(this);
        }

        boolean hasVulkanMod = GameRunner.hasVulkanMod(instance.getGameDirectory());
        String launchDriver = instance.getLaunchDriver();
        boolean explicitCustomDriver = launchDriver != null && !launchDriver.isEmpty()
                && !"builtin".equalsIgnoreCase(launchDriver);
        if (!PREF_ZINK_PREFER_SYSTEM_DRIVER || (hasVulkanMod && explicitCustomDriver)) {
            mGameRenderer.overrideVulkanDriver(launchDriver);
        } else {
            mGameRenderer.clearCustomVulkanDriver();
        }
        if (hasVulkanMod && System.getenv("LIBRE_CUSTOM_VULKAN_DRIVER") != null) {
            git.artdeell.mojoexec.MojoExec.preloadVulkan();
        }

        AsyncAssetManager.extractDefaultSettings(this, instance.getGameDirectory());
        MCOptionUtils.load(instance.getGameDirectory().getAbsolutePath());

        Intent gameServiceIntent = new Intent(this, GameService.class);
        // Start the service a bit early
        ContextCompat.startForegroundService(this, gameServiceIntent);
        initLayout(R.layout.activity_basemain);

        Platform.initialize(this, launcherGLView);

        mGyroControl = new GyroControl(this);

        // Enabling this on TextureView results in a broken white result
        if(PREF_USE_ALTERNATE_SURFACE) getWindow().setBackgroundDrawable(null);
        else getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));

        // Set the sustained performance mode for available APIs
        if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
            getWindow().setSustainedPerformanceMode(PREF_SUSTAINED_PERFORMANCE);

        // Request maximum supported Display.Mode refresh rate (e.g. 120Hz/144Hz)
        if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                android.view.Display display = null;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    display = getDisplay();
                }
                if (display == null) {
                    display = getWindowManager().getDefaultDisplay();
                }
                if (display != null) {
                    android.view.Display.Mode[] modes = display.getSupportedModes();
                    android.view.Display.Mode bestMode = null;
                    float highestRate = 0.0f;
                    for (android.view.Display.Mode mode : modes) {
                        if (mode.getRefreshRate() > highestRate) {
                            highestRate = mode.getRefreshRate();
                            bestMode = mode;
                        }
                    }
                    if (bestMode != null) {
                        WindowManager.LayoutParams params = getWindow().getAttributes();
                        params.preferredDisplayModeId = bestMode.getModeId();
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            params.preferredRefreshRate = highestRate;
                        }
                        getWindow().setAttributes(params);
                        Log.i("GameActivity", "Applied maximum display refresh rate: " + highestRate + "Hz (mode " + bestMode.getModeId() + ")");
                    }
                }
            } catch (Throwable t) {
                Log.w("GameActivity", "Could not set maximum refresh rate", t);
            }
        }

        // This is required on Android 10 for the insets listener
        // https://issuetracker.google.com/issues/266331465
        boolean androidCompat = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q;
        if(androidCompat)
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        // Make keyboard pan the activity so the user sees what they're typing
        ViewCompat.setOnApplyWindowInsetsListener(getWindow().getDecorView(), (view, insets) -> {
            if(launcherGLView.mSurface == null)
                return insets;
            ViewPropertyAnimator animSurface = launcherGLView.mSurface.animate()
                    .setDuration(100);
            ViewPropertyAnimator animCursor = launcherGLView.mCursorView.animate()
                    .setDuration(100);
            if(!insets.isVisible(WindowInsetsCompat.Type.ime())){
                animSurface.translationY(0).start();
                animCursor.translationY(0).start();
                mImeHeight = 0;
                if(androidCompat) {
                    // AndroidX keeps SystemUI visible for some reason after IME session
                    view.postDelayed(() -> {
                        view.setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN);
                    }, 150);
                }
                return insets;
            }
            if(mForcedPanningHeight == 0 && !LauncherPreferences.PREF_KEYBOARD_AUTOPANNING)
                return insets;
            mImeHeight = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
            int translationY;
            // Autopanning (if keyboardPan wasn't clicked)
            if(mForcedPanningHeight == 0) {
                translationY = Tools.getTranslationFromCursorY(
                        (int)(Platform.cursorY * launcherGLView.getCursorRatioY() + 100),
                        launcherGLView.getHeight(),
                        mImeHeight,
                        0
                );
            } else
                translationY = mForcedPanningHeight == -1 ? mImeHeight : Math.clamp(mImeHeight - mForcedPanningHeight, 0, mImeHeight);
            animSurface.translationY(-translationY).start();
            animCursor.translationY(-translationY).start();
            return insets;
        });

        ingameControlsEditorArrayAdapter = new ArrayAdapter<>(this,
                R.layout.item_drawer_menu, getResources().getStringArray(R.array.menu_customcontrol));
        ingameControlsEditorListener = (parent, view, position, id) -> {
            switch(position) {
                case 0: mControlLayout.addNewControlButton(new ControlData("New")); break;
                case 1: mControlLayout.addNewDrawer(new ControlDrawerData()); break;
                case 2: mControlLayout.addNewJoystickButton(new ControlJoystickData()); break;
                case 3: mControlLayout.openLoadDialog(); break;
                case 4: mControlLayout.openSaveDialog(this); break;
                case 5: mControlLayout.openSetDefaultDialog(); break;
                case 6: mControlLayout.openExitDialog(this);
            }
        };

        // Recompute the gui scale when options are changed
        MCOptionUtils.MCOptionListener optionListener = MCOptionUtils::getMcScale;
        MCOptionUtils.addMCOptionListener(optionListener);
        mControlLayout.setModifiable(false);

        // Set the activity for the executor. Must do this here, or else Tools.showErrorRemote() may not
        // execute the correct method
        ContextExecutor.setActivity(this);
        //Now, attach to the service. The game will only start when this happens, to make sure that we know the right state.
        bindService(gameServiceIntent, this, 0);
    }

    protected void initLayout(int resId) {
        setContentView(resId);
        bindValues();
        mControlLayout.setMenuListener(this);

        mDrawerPullButton.setOnClickListener(v -> onClickedMenu());
        drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED);
        launcherGLView.mCursorView.setCursorScale(LauncherPreferences.PREF_MOUSESCALE);
        weakCursor = new WeakReference<>(launcherGLView.mCursorView);

        try {
            File latestLogFile = new File(Tools.DIR_GAME_HOME, "latestlog.txt");
            if(!latestLogFile.exists() && !latestLogFile.createNewFile())
                throw new IOException("Failed to create a new log file");
            Logger.begin(latestLogFile.getAbsolutePath());

            Intent activityIntent = getIntent();
            Bundle extras = Objects.requireNonNull(activityIntent.getExtras());
            String version = extras.getString(INTENT_LAUNCH_VERSION);
            File[] classpath = (File[]) extras.getSerializable(INTENT_LAUNCH_CLASSPATH);

            activityIntent.removeExtra(INTENT_LAUNCH_VERSION);
            activityIntent.removeExtra(INTENT_LAUNCH_CLASSPATH);

            setIntent(activityIntent);

            setTitle("LibreLauncher (" + version + ")");

            // Menu
            ScreenRecorderService.loadSavedReplayDuration(this);
            ScreenRecorderService.attachGameView(launcherGLView);
            gameActionMenuItems = new ArrayList<>(Arrays.asList(getResources().getStringArray(R.array.menu_ingame)));
            gameActionArrayAdapter = new ArrayAdapter<>(this,
                    R.layout.item_drawer_menu, gameActionMenuItems);
            ScreenRecorderService.setStateListener(this::refreshRecorderUi);
            gameActionClickListener = (parent, view, position, id) -> {
                if (view != null) {
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                }
                switch(position) {
                     case 0: dialogForceClose(GameActivity.this); break;
                     case 1: openLogOutput(); break;
                     case 2: dialogSendCustomKey(); break;
                     case 3: CallbackBridge.sendKeyCombo(KeyEvent.KEYCODE_F3, KeyEvent.KEYCODE_F4); break;
                     case 4: CallbackBridge.sendKeyCombo(KeyEvent.KEYCODE_F3, KeyEvent.KEYCODE_F6); break;
                     case 5: openQuickSettings(); break;
                     case 6: openCustomControls(); break;
                     case 7: togglePerformanceOverlay(); break;
                     case 8: toggleHibernateAfk(); break;
                     case 9: LiveResolutionManager.showResolutionDialog(GameActivity.this, launcherGLView, mHotbarView, instance); break;
                     case 10:
                         if (mReplayBufferUi != null) {
                             mReplayBufferUi.showRecorderDialog(GameActivity.this);
                         }
                         break;
                }
                drawerLayout.closeDrawers();
            };
            navDrawer.setAdapter(gameActionArrayAdapter);
            navDrawer.setOnItemClickListener(gameActionClickListener);
            drawerLayout.closeDrawers();
            refreshRecorderUi();

            launcherGLView.setSurfaceReadyListener(() -> {
                try {
                    Tools.runOnUiThread(() -> { if(PREF_VIRTUAL_MOUSE_START) launcherGLView.mCursorView.setVisibility(View.VISIBLE); });
                    if(version == null || classpath == null) {
                        Tools.runOnUiThread(()->{
                            Toast.makeText(this, R.string.main_please_restart, Toast.LENGTH_LONG).show();
                            finish();
                        });
                        return;
                    }
                    runCraft(version, classpath);
                }catch (Throwable e){
                    Tools.showErrorRemote(e);
                }
            });
        } catch (Throwable e) {
            Tools.showError(this, e, true);
        }
    }

    private void loadControls() {
        String targetPath = (mActiveControlsPath != null && new File(mActiveControlsPath).isFile())
                ? mActiveControlsPath
                : instance.getLaunchControls();
        try {
            // Load keys
            mControlLayout.loadLayout(targetPath);
            mActiveControlsPath = mControlLayout.getCurrentLayoutPath();
        } catch(IOException e) {
            try {
                Log.w("MainActivity", "Unable to load the control file, loading the default now", e);
                mControlLayout.loadLayout(Tools.CTRLDEF_FILE);
                mActiveControlsPath = mControlLayout.getCurrentLayoutPath();
            } catch (IOException ioException) {
                Tools.showError(this, ioException);
            }
        } catch (Throwable th) {
            Tools.showError(this, th);
        }
        mControlsInitialized = true;
        mDrawerPullButton.setVisibility(mControlLayout.hasMenuButton() ? View.GONE : View.VISIBLE);
        mControlLayout.setControlVisible(true);
    }

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        // Post to get the correct display dimensions after layout.
        mControlLayout.post(()->{
            Tools.getDisplayMetrics(this);
            if (!mControlsInitialized) {
                loadControls();
            } else if (!isInEditor) {
                mControlLayout.refreshControlButtonPositions();
            }
        });
    }

    /** Boilerplate binding */
    private void bindValues(){
        mControlLayout = findViewById(R.id.main_control_layout);
        launcherGLView = findViewById(R.id.main_game_render_view);
        drawerLayout = findViewById(R.id.main_drawer_options);
        navDrawer = findViewById(R.id.main_navigation_view);
        loggerView = findViewById(R.id.mainLoggerView);
        touchCharInput = findViewById(R.id.mainTouchCharInput);
        mDrawerPullButton = findViewById(R.id.drawer_button);
        mHotbarView = findViewById(R.id.hotbar_view);
        mLoadingScreen = findViewById(R.id.main_loading_screen);

        FrameLayout contentFrame = findViewById(R.id.content_frame);
        FrameLayout hudOverlayContainer = findViewById(R.id.hud_overlay_container);
        mHibernateAfkManager = new HibernateAfkManager(this, contentFrame);
        mHibernateAfkManager.setOnSurfaceDownscale(scale -> {
            if (launcherGLView != null) {
                launcherGLView.applyDownscaleFactor(scale);
            }
            return null;
        });
        launcherGLView.setResolutionChangedListener(() -> {
            if (mHotbarView != null) mHotbarView.onResolutionChanged();
        });
        if (instance != null && instance.customResolutionWidth > 0 && instance.customResolutionHeight > 0) {
            launcherGLView.setCustomResolution(instance.customResolutionWidth, instance.customResolutionHeight);
        }
        mHibernateAfkManager.startThermalMonitoring();

        mTelemetryOverlayView = new TelemetryOverlayView(this);

        // Place telemetry pill in sibling overlay container outside ControlLayout,
        // defaulting top-right with clearance for DrawerPullButton (44dp) and top-left DEBUG button.
        FrameLayout.LayoutParams overlayParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        overlayParams.gravity = Gravity.TOP | Gravity.END;
        overlayParams.setMargins(
                0,
                (int) Tools.dpToPx(8),
                (int) Tools.dpToPx(56),
                0
        );
        hudOverlayContainer.addView(mTelemetryOverlayView, overlayParams);
        if(LauncherPreferences.PREF_PERF_OVERLAY) {
            mTelemetryOverlayView.start();
        } else {
            mTelemetryOverlayView.stop();
        }

        ScreenRecorderService.loadSavedReplayDuration(this);
        mReplayBufferUi = new ReplayBufferUi(
                this,
                () -> {
                    toggleScreenRecording();
                    return kotlin.Unit.INSTANCE;
                },
                enabled -> {
                    ScreenRecorderService.attachGameView(launcherGLView);
                    if (enabled) {
                        requestAudioCaptureAndRun(PENDING_START_REPLAY);
                    } else {
                        ScreenRecorderService.setReplayBufferEnabled(GameActivity.this, false);
                    }
                    return kotlin.Unit.INSTANCE;
                },
                seconds -> {
                    ScreenRecorderService.setReplayDurationSeconds(GameActivity.this, seconds);
                    return kotlin.Unit.INSTANCE;
                },
                closeDialog -> {
                    ScreenRecorderService.saveReplayClip(GameActivity.this);
                    if (closeDialog && mReplayBufferUi != null) {
                        mReplayBufferUi.dismissDialog();
                    }
                    return kotlin.Unit.INSTANCE;
                }
        );
        FrameLayout.LayoutParams quickSaveParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        quickSaveParams.gravity = Gravity.TOP | Gravity.END;
        quickSaveParams.setMargins(
                0,
                (int) Tools.dpToPx(48),
                (int) Tools.dpToPx(16),
                0
        );
        hudOverlayContainer.addView(mReplayBufferUi.getQuickActionPill(), quickSaveParams);
    }

    @Override
    public void onResume() {
        super.onResume();
        ContextExecutor.setActivity(this);
        if(PREF_ENABLE_GYRO) mGyroControl.enable();
        if (mHibernateAfkManager != null) mHibernateAfkManager.startThermalMonitoring();
        if(mTelemetryOverlayView != null && LauncherPreferences.PREF_PERF_OVERLAY) {
            mTelemetryOverlayView.start();
        }
        if (mControlsInitialized && !isInEditor && mControlLayout != null) {
            mControlLayout.post(() -> mControlLayout.refreshControlButtonPositions());
        }
        refreshRecorderUi();
        PlayTimeTracker.onGameResume(this, instance != null ? instance.getKey() : null);
        mPlayTimeHandler.removeCallbacks(mPlayTimeFlushRunnable);
        mPlayTimeHandler.postDelayed(mPlayTimeFlushRunnable, 60000);
        PLATFORM.setHovered(true);
    }

    @Override
    protected void onPause() {
        ContextExecutor.clearActivity();
        mPlayTimeHandler.removeCallbacks(mPlayTimeFlushRunnable);
        PlayTimeTracker.onGamePause(this, instance != null ? instance.getKey() : null);
        mGyroControl.disable();
        if (mControlLayout != null) {
            mControlLayout.releaseActiveControls();
        }
        // Avoid going through the JNI each time.
        if (Platform.isGrabbing()){
            CallbackBridge.sendKeyPress(KeyEvent.KEYCODE_ESCAPE);
        }
        if(mQuickSettingSideDialog != null) {
            mQuickSettingSideDialog.cancel();
        }
        if (mTelemetryOverlayView != null) {
            mTelemetryOverlayView.stop();
        }
        if (mHibernateAfkManager != null) {
            mHibernateAfkManager.stopThermalMonitoring();
            if (mHibernateAfkManager.isAfk()) {
                mHibernateAfkManager.exitAfk();
            }
        }
        PLATFORM.setHovered(false);
        super.onPause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        PLATFORM.setVisible(true);
    }

    @Override
    protected void onStop() {
        PLATFORM.setVisible(false);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        org.libre.launcher.TouchScaleState.reset();
        ScreenRecorderService.setStateListener(null);
        ScreenRecorderService.attachGameView(null);
        ScreenRecorderService.stopAll(this);
        mPlayTimeHandler.removeCallbacks(mPlayTimeFlushRunnable);
        PlayTimeTracker.onGamePause(this, instance != null ? instance.getKey() : null);
        ContextExecutor.clearActivity();
        FileDialogBridge.cancelAll();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);

        if(mGyroControl != null) mGyroControl.updateOrientation();
        // Layout resize is practically guaranteed on a configuration change, and `onConfigurationChanged`
        // does not implicitly start a layout. So, request a layout and expect the screen dimensions to be valid after the]
        // post.
        if(mControlLayout == null) return;
        mControlLayout.requestLayout();
        mControlLayout.post(()->{
            // Child of mControlLayout, so refreshing size here is correct
            if (launcherGLView.hasCustomResolution()) {
                launcherGLView.reapplyCurrentResolution();
            } else {
                launcherGLView.refreshSize();
            }
            mControlLayout.refreshControlButtonPositions();
        });
    }

    @Override
    protected void onPostResume() {
        super.onPostResume();
        if(mLoadingScreen != null && !(PLATFORM instanceof DummyBackend)) hideLoadingScreen();
        if(launcherGLView != null)  // Useful when backing out of the app
            Tools.MAIN_HANDLER.postDelayed(() -> {
                if (launcherGLView.hasCustomResolution()) {
                    launcherGLView.reapplyCurrentResolution();
                } else {
                    launcherGLView.refreshSize();
                }
            }, 500);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if(FileDialogBridge.handleActivityResult(requestCode, resultCode, data)) return;

        if (requestCode == REQ_CODE_RECORDER_AUDIO_CAPTURE) {
            int action = mPendingRecorderAction;
            mPendingRecorderAction = PENDING_NONE;
            int projCode = (resultCode == Activity.RESULT_OK && data != null) ? resultCode : Activity.RESULT_CANCELED;
            Intent projData = (resultCode == Activity.RESULT_OK && data != null) ? data : null;
            dispatchPendingRecorderAction(action, projCode, projData);
            return;
        }

        if (requestCode == 1 && resultCode == Activity.RESULT_OK) {
            // Reload PREF_DEFAULTCTRL_PATH
            // If the storage root got unmounted/unreadable we won't be able to load the file anyway,
            // and MissingStorageActivity will be started.
            if(!Tools.checkStorageRoot(this)) return;
            LauncherPreferences.loadPreferences(getApplicationContext());
            try {
                mControlLayout.loadLayout(LauncherPreferences.PREF_DEFAULTCTRL_PATH);
                mActiveControlsPath = mControlLayout.getCurrentLayoutPath();
                mControlsInitialized = true;
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    private void runCraft(String versionId, File[] classpath) throws Throwable {
        Logger.appendToLog("--------- Starting game with Launcher Debug!");
        Tools.printLauncherInfo(versionId, instance.getLaunchArgs(), mGameRenderer.getCurrentRenderer(), this);
        JREUtils.redirectAndPrintJRELog();

        // Show Angelica + SFPEW notice
        if (mGameRenderer.getCurrentRenderer() instanceof GLESRenderSpec.SFPEWRenderSpec
                && GameRunner.hasAngelica(instance.getGameDirectory())) {
            Tools.runOnUiThread(() -> Toast.makeText(this, R.string.angelica_found_sfpew_notice, Toast.LENGTH_LONG).show());
        }

        GameRunner.launchGame(this, account, instance, versionId, classpath, mGameRenderer);
        //Note that we actually stall in the above function, even if the game crashes. But let's be safe.
        Tools.runOnUiThread(()-> mServiceBinder.isActive = false);
    }

    private void dialogSendCustomKey() {
        String[] baseKeys = KeycodeUtils.generateKeyName();
        String[] debugCombos = {
            "F3 + F4 (Gamemode Switcher)",
            "F3 + F6 (Debug Options & Scale)",
            "F3 + B (Hitboxes)",
            "F3 + G (Chunk Borders)",
            "F3 + H (Tooltips)",
            "F3 (Debug Screen)"
        };
        String[] allItems = new String[debugCombos.length + baseKeys.length];
        System.arraycopy(debugCombos, 0, allItems, 0, debugCombos.length);
        System.arraycopy(baseKeys, 0, allItems, debugCombos.length, baseKeys.length);

        AlertDialog.Builder dialog = new MaterialAlertDialogBuilder(this);
        dialog.setTitle(R.string.control_customkey);
        dialog.setItems(allItems, (dInterface, position) -> {
            switch (position) {
                case 0: CallbackBridge.sendKeyCombo(KeyEvent.KEYCODE_F3, KeyEvent.KEYCODE_F4); break;
                case 1: CallbackBridge.sendKeyCombo(KeyEvent.KEYCODE_F3, KeyEvent.KEYCODE_F6); break;
                case 2: CallbackBridge.sendKeyCombo(KeyEvent.KEYCODE_F3, KeyEvent.KEYCODE_B); break;
                case 3: CallbackBridge.sendKeyCombo(KeyEvent.KEYCODE_F3, KeyEvent.KEYCODE_G); break;
                case 4: CallbackBridge.sendKeyCombo(KeyEvent.KEYCODE_F3, KeyEvent.KEYCODE_H); break;
                case 5: CallbackBridge.sendKeyPress(KeyEvent.KEYCODE_F3); break;
                default: KeycodeUtils.execKeyIndex(position - debugCombos.length); break;
            }
        });
        dialog.show();
    }

    boolean isInEditor;
    private void openCustomControls() {
        if(ingameControlsEditorListener == null || ingameControlsEditorArrayAdapter == null) return;

        mControlsVisibleBeforeEditor = mControlLayout.areControlVisible();
        mControlLayout.setModifiable(true);
        if (mReplayBufferUi != null) {
            mReplayBufferUi.dismissDialog();
            mReplayBufferUi.setInEditor(true);
        }
        navDrawer.setAdapter(ingameControlsEditorArrayAdapter);
        navDrawer.setOnItemClickListener(ingameControlsEditorListener);
        mDrawerPullButton.setVisibility(View.VISIBLE);
        isInEditor = true;
    }

    private void openLogOutput() {
        loggerView.setVisibility(View.VISIBLE);
    }

    private void openQuickSettings() {
        if(mQuickSettingSideDialog == null) {
            mQuickSettingSideDialog = new QuickSettingSideDialog(this, mControlLayout) {
                @Override
                public void onResolutionChanged() {
                    if (launcherGLView.hasCustomResolution()) {
                        launcherGLView.clearCustomResolution();
                        if (instance != null && (instance.customResolutionWidth > 0 || instance.customResolutionHeight > 0)) {
                            instance.customResolutionWidth = 0;
                            instance.customResolutionHeight = 0;
                            instance.maybeWrite();
                        }
                    } else {
                        launcherGLView.refreshSize();
                    }
                    mHotbarView.onResolutionChanged();
                }

                @Override
                public void onGyroStateChanged() {
                    mGyroControl.updateOrientation();
                    if (PREF_ENABLE_GYRO) {
                        mGyroControl.enable();
                    } else {
                        mGyroControl.disable();
                    }
                }

                @Override
                public void onButtonTransparencyChanged() {
                    mControlLayout.updateButtonOpacity();
                }
            };
        }
        mQuickSettingSideDialog.appear(true);
    }

    public static void toggleMouse(Context ctx) {
        // Avoid going through the JNI each time.
        if (Platform.isGrabbing()) return;
        GameCursorView cursorView = Tools.getWeakReference(weakCursor);
        if(cursorView == null) return;
        int toastString = 0;
        switch (cursorView.getVisibility()) {
            case View.GONE:
            case View.INVISIBLE:
                toastString = R.string.control_mouseon;
                cursorView.setVisibility(View.VISIBLE);
                break;
            case View.VISIBLE:
                toastString = R.string.control_mouseoff;
                cursorView.setVisibility(View.GONE);
                break;
        }

        if(toastString != 0) Toast.makeText(ctx, toastString, Toast.LENGTH_SHORT).show();
    }

    private void togglePerformanceOverlay() {
        if (mTelemetryOverlayView == null) return;
        if (mTelemetryOverlayView.getVisibility() == View.VISIBLE) {
            mTelemetryOverlayView.stop();
            LauncherPreferences.DEFAULT_PREF.edit().putBoolean("perf_overlay", false).apply();
            LauncherPreferences.PREF_PERF_OVERLAY = false;
            Toast.makeText(this, "Performance Overlay Hidden", Toast.LENGTH_SHORT).show();
        } else {
            mTelemetryOverlayView.start();
            LauncherPreferences.DEFAULT_PREF.edit().putBoolean("perf_overlay", true).apply();
            LauncherPreferences.PREF_PERF_OVERLAY = true;
            Toast.makeText(this, "Performance Overlay Enabled", Toast.LENGTH_SHORT).show();
        }
    }

    private void toggleHibernateAfk() {
        if (mHibernateAfkManager != null) {
            mHibernateAfkManager.toggleAfk();
        }
    }

    private void refreshRecorderUi() {
        if (mReplayBufferUi != null) {
            mReplayBufferUi.refresh();
        }
    }

    private void toggleScreenRecording() {
        if (ScreenRecorderService.isRecording()) {
            ScreenRecorderService.stopRecording(this);
            return;
        }
        ScreenRecorderService.attachGameView(launcherGLView);
        requestAudioCaptureAndRun(PENDING_START_RECORDING);
    }

    private void requestAudioCaptureAndRun(int pendingAction) {
        ScreenRecorderService.loadSettings(this);
        if (!ScreenRecorderService.isAndroidAudioMode()
                || ScreenRecorderService.isPipelineRunning()
                || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            dispatchPendingRecorderAction(pendingAction, Activity.RESULT_CANCELED, null);
            return;
        }
        mPendingRecorderAction = pendingAction;
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            if (mAudioPermissionDeclinedThisSession) {
                mPendingRecorderAction = PENDING_NONE;
                dispatchPendingRecorderAction(pendingAction, Activity.RESULT_CANCELED, null);
                return;
            }
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_CODE_RECORDER_AUDIO_PERM);
            return;
        }
        launchMediaProjectionPrompt(pendingAction);
    }

    private void launchMediaProjectionPrompt(int pendingAction) {
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) {
                mPendingRecorderAction = PENDING_NONE;
                dispatchPendingRecorderAction(pendingAction, Activity.RESULT_CANCELED, null);
                return;
            }
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CODE_RECORDER_AUDIO_CAPTURE);
        } catch (Throwable t) {
            Log.w("GameActivity", "MediaProjection prompt failed, starting video-only", t);
            mPendingRecorderAction = PENDING_NONE;
            dispatchPendingRecorderAction(pendingAction, Activity.RESULT_CANCELED, null);
        }
    }

    private void dispatchPendingRecorderAction(int action, int projCode, Intent projData) {
        ScreenRecorderService.attachGameView(launcherGLView);
        if (action == PENDING_START_RECORDING) {
            ScreenRecorderService.startRecordingWithAudio(this, projCode, projData);
        } else if (action == PENDING_START_REPLAY) {
            ScreenRecorderService.setReplayBufferEnabledWithAudio(this, true, projCode, projData);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CODE_RECORDER_AUDIO_PERM) {
            int action = mPendingRecorderAction;
            if (action == PENDING_NONE) return;
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                launchMediaProjectionPrompt(action);
            } else {
                mAudioPermissionDeclinedThisSession = true;
                mPendingRecorderAction = PENDING_NONE;
                dispatchPendingRecorderAction(action, Activity.RESULT_CANCELED, null);
            }
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (mHibernateAfkManager != null && mHibernateAfkManager.isAfk()) {
            mHibernateAfkManager.exitAfk();
            return true;
        }
        LibreTelemetry.nativeNotifyInput();
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (mHibernateAfkManager != null && mHibernateAfkManager.isAfk()) {
            mHibernateAfkManager.exitAfk();
            return true;
        }
        LibreTelemetry.nativeNotifyInput();
        if(isInEditor) {
            if(event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if(event.getAction() == KeyEvent.ACTION_DOWN) mControlLayout.askToExit(this);
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        // Map raw USB/Bluetooth mouse side buttons (Mouse4 / Mouse5) directly without triggering back navigation
        int eventSource = event.getSource();
        boolean isMouse = (eventSource & InputDevice.SOURCE_MOUSE) != 0
                || (eventSource & InputDevice.SOURCE_MOUSE_RELATIVE) != 0
                || (event.getDevice() != null && (event.getDevice().getSources() & InputDevice.SOURCE_MOUSE) != 0);
        if (isMouse) {
            boolean isDown = event.getAction() == KeyEvent.ACTION_DOWN;
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK || event.getKeyCode() == KeyEvent.KEYCODE_NAVIGATE_PREVIOUS) {
                CallbackBridge.sendMouseButton(MotionEvent.BUTTON_BACK, isDown);
                return true;
            } else if (event.getKeyCode() == KeyEvent.KEYCODE_FORWARD || event.getKeyCode() == KeyEvent.KEYCODE_NAVIGATE_NEXT) {
                CallbackBridge.sendMouseButton(MotionEvent.BUTTON_FORWARD, isDown);
                return true;
            }
        }

        boolean handleEvent;
        if(!(handleEvent = launcherGLView.processKeyEvent(event))) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && !touchCharInput.isEnabled()) {
                if(event.getAction() != KeyEvent.ACTION_UP) return true; // We eat it anyway
                CallbackBridge.sendKeyPress(KeyEvent.KEYCODE_ESCAPE);
                return true;
            }
        }
        return handleEvent;
    }

    public static void switchKeyboardState(boolean panning) {
        if(touchCharInput != null) {
            touchCharInput.switchKeyboardState();
            GameActivity.mForcedPanningHeight = panning ? -1 : 0;
        }
    }
    public static void toggleKeyboardState(boolean state, int panningHeight) {
        if(touchCharInput != null) {
            touchCharInput.setKeyboardState(state);
            GameActivity.mForcedPanningHeight = panningHeight;
        }
    }

    public void hideLoadingScreen(){
        if(mLoadingScreen == null) return;
        ((TextView) mLoadingScreen.findViewById(R.id.main_loading_screen_text)).setText(getString(R.string.loading_screen_booted, PLATFORM.backendName()));
        mLoadingScreen.animate()
                .alpha(0f)
                .setDuration(300)
                .withEndAction(() -> {
                    ((ViewGroup) mLoadingScreen.getParent()).removeView(mLoadingScreen);
                    mLoadingScreen = null;
                })
                .start();
    }

    @Override
    public void onClickedMenu() {
        drawerLayout.openDrawer(navDrawer);
        navDrawer.requestLayout();
    }

    @Override
    public void exitEditor() {
        String savedPath = mControlLayout.getCurrentLayoutPath();
        if (savedPath != null && new File(savedPath).isFile()) {
            mActiveControlsPath = savedPath;
        }
        String reloadPath = (mActiveControlsPath != null && new File(mActiveControlsPath).isFile())
                ? mActiveControlsPath
                : instance.getLaunchControls();
        try {
            mControlLayout.loadLayout((CustomControls) null);
            mControlLayout.setModifiable(false);
            mControlLayout.loadLayout(reloadPath);
            mControlLayout.setControlVisible(mControlsVisibleBeforeEditor);
            mControlLayout.refreshControlButtonPositions();
            mControlsInitialized = true;
            mActiveControlsPath = mControlLayout.getCurrentLayoutPath();
            mDrawerPullButton.setVisibility(mControlLayout.hasMenuButton() ? View.GONE : View.VISIBLE);
        } catch (Exception e) {
            Tools.showError(this, e);
        }

        if (mTelemetryOverlayView != null && LauncherPreferences.PREF_PERF_OVERLAY) {
            mTelemetryOverlayView.start();
        }
        if (mReplayBufferUi != null) {
            mReplayBufferUi.setInEditor(false);
        }
        navDrawer.setAdapter(gameActionArrayAdapter);
        navDrawer.setOnItemClickListener(gameActionClickListener);
        isInEditor = false;
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder service) {
        GameService.LocalBinder localBinder = (GameService.LocalBinder) service;
        mServiceBinder = localBinder;
        launcherGLView.start(localBinder.isActive);
        localBinder.isActive = true;
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {

    }

    /*
     * Android 14 (or some devices, at least) seems to dispatch the the captured mouse events as trackball events
     * due to a bug(?) somewhere(????)
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    private boolean checkCaptureDispatchConditions(MotionEvent event) {
        int eventSource = event.getSource();
        // On my device, the mouse sends events as a relative mouse device.
        // Not comparing with == here because apparently `eventSource` is a mask that can
        // sometimes indicate multiple sources, like in the case of InputDevice.SOURCE_TOUCHPAD
        // (which is *also* an InputDevice.SOURCE_MOUSE when controlling a cursor)
        return (eventSource & InputDevice.SOURCE_MOUSE_RELATIVE) != 0 ||
                (eventSource & InputDevice.SOURCE_MOUSE) != 0;
    }

    @Override
    public boolean dispatchTrackballEvent(MotionEvent ev) {
        if(Tools.isAndroid8OrHigher() && checkCaptureDispatchConditions(ev))
            return launcherGLView.dispatchCapturedPointerEvent(ev);
        else return super.dispatchTrackballEvent(ev);
    }
}
