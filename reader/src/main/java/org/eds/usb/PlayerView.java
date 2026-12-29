package org.eds.usb;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.util.*;
import java.util.concurrent.Executor;

/** Fullscreen video and controls. All view and event state is owned by the main thread. */
final class PlayerView extends FrameLayout {
    private static final int MINT=0xff71e5c3, WHITE=Color.WHITE, DIM=0xb0101c22;
    private static final int FULL=LayoutParams.MATCH_PARENT, WRAP=LayoutParams.WRAP_CONTENT;
    private static final int STEPS=100000;
    private final Activity activity;
    private final Runnable error;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final AudioFocusRequest focus;
    private final VLCVideoLayout screen;
    private final FrameLayout controls;
    private final ImageButton toggle, unlock;
    private final TextView elapsed, total, speed, hint, backward, forward, interval;
    private final SeekBar timeline;
    private final ProgressBar spinner;
    private final PlayerGestures gestures;
    private final int orientation;
    private LibVLC vlc;
    private MediaPlayer engine;
    private PlaybackFile file;
    private AlertDialog dialog;
    private boolean closed, playing, ended, scrubbing, locked, cropped, listening, ready, video;
    private int seconds;
    private long length, pending=-1, pendingUntil, restartAt=-1;
    private float rate=1;
    private final Runnable hide=() -> showControls(false);
    private final Runnable clearHint=() -> hintGone();
    private final BroadcastReceiver unplugged=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) { pause(); }
    };

    PlayerView(Activity activity,String name,Runnable back,Runnable error) {
        super(activity);
        this.activity=activity;
        this.error=error;
        orientation=activity.getRequestedOrientation();
        seconds=activity.getPreferences(Context.MODE_PRIVATE).getInt("jump",10);
        audio=activity.getSystemService(AudioManager.class);
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setOnAudioFocusChangeListener(change -> { if (change<0) pause(); },ui).build();
        setBackgroundColor(Color.BLACK);
        screen=new VLCVideoLayout(activity);
        addView(screen,FULL,FULL);
        View touch=new View(activity);
        gestures=new PlayerGestures(activity,this,touch);
        touch.setContentDescription("Mostrar u ocultar controles");
        touch.setOnClickListener(v -> toggleControls());
        touch.setOnTouchListener(gestures);
        addView(touch,FULL,FULL);
        controls=new FrameLayout(activity);
        addView(controls,FULL,FULL);
        controls.setOnApplyWindowInsetsListener((v,i) -> {
            int left=i.getSystemWindowInsetLeft(), right=i.getSystemWindowInsetRight();
            int top=i.getSystemWindowInsetTop(), bottom=i.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT>=28 && i.getDisplayCutout()!=null) {
                DisplayCutout cut=i.getDisplayCutout();
                left=Math.max(left,cut.getSafeInsetLeft());
                right=Math.max(right,cut.getSafeInsetRight());
                top=Math.max(top,cut.getSafeInsetTop());
            }
            v.setPadding(left,top,right,bottom);
            return i;
        });

        LinearLayout header=row();
        header.setPadding(dp(6),dp(4),dp(6),dp(16));
        header.setBackground(shade(GradientDrawable.Orientation.TOP_BOTTOM));
        header.addView(icon(R.drawable.back,"Volver a la carpeta",back),dp(48),dp(48));
        TextView title=text(name,16);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        title.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        title.setPadding(dp(8),0,dp(8),0);
        header.addView(title,new LinearLayout.LayoutParams(0,dp(48),1));
        header.addView(icon(R.drawable.more,"Audio y gestos",this::options),dp(48),dp(48));
        controls.addView(header,new LayoutParams(FULL,WRAP,Gravity.TOP));

        LinearLayout center=row();
        backward=jumpButton(center,-1);
        toggle=icon(R.drawable.play,"Reproducir",this::togglePlay);
        toggle.setBackground(pill(MINT));
        LinearLayout.LayoutParams middle=new LinearLayout.LayoutParams(dp(66),dp(66));
        middle.setMargins(dp(26),0,dp(26),0);
        center.addView(toggle,middle);
        forward=jumpButton(center,1);
        controls.addView(center,new LayoutParams(WRAP,WRAP,Gravity.CENTER));

        LinearLayout footer=new LinearLayout(activity);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(dp(16),dp(14),dp(16),dp(8));
        footer.setBackground(shade(GradientDrawable.Orientation.BOTTOM_TOP));
        LinearLayout times=row();
        elapsed=text("0:00",13);
        elapsed.setTextColor(MINT);
        total=text("–:––",13);
        times.addView(elapsed);
        timeline=new SeekBar(activity);
        timeline.setContentDescription("Posición de reproducción");
        timeline.setMax(STEPS);
        timeline.setEnabled(false);
        timeline.setProgressTintList(ColorStateList.valueOf(MINT));
        timeline.setThumbTintList(ColorStateList.valueOf(MINT));
        timeline.setProgressBackgroundTintList(ColorStateList.valueOf(0x60ffffff));
        times.addView(timeline,new LinearLayout.LayoutParams(0,dp(42),1));
        times.addView(total);
        footer.addView(times);
        LinearLayout actions=row();
        speed=chip("1×","Velocidad",this::chooseSpeed);
        interval=chip("","Intervalo de salto",this::changeInterval);
        updateInterval();
        actions.addView(speed,dp(62),dp(44));
        LinearLayout.LayoutParams jumpParams=new LinearLayout.LayoutParams(dp(56),dp(44));
        jumpParams.setMarginStart(dp(8));
        actions.addView(interval,jumpParams);
        actions.addView(new Space(activity),new LinearLayout.LayoutParams(0,1,1));
        actions.addView(icon(R.drawable.lock,"Bloquear controles",this::lockControls),dp(46),dp(46));
        actions.addView(icon(R.drawable.fit,"Ajustar o llenar pantalla",this::fit),dp(46),dp(46));
        actions.addView(icon(R.drawable.rotate,"Girar pantalla",this::rotate),dp(46),dp(46));
        footer.addView(actions);
        controls.addView(footer,new LayoutParams(FULL,WRAP,Gravity.BOTTOM));

        unlock=icon(R.drawable.lock,"Desbloquear controles",this::lockControls);
        unlock.setBackground(pill(DIM));
        unlock.setVisibility(GONE);
        LayoutParams unlockParams=new LayoutParams(dp(52),dp(52),Gravity.CENTER_VERTICAL|Gravity.END);
        unlockParams.setMarginEnd(dp(32));
        addView(unlock,unlockParams);
        hint=text("",15);
        hint.setBackground(pill(0xe018282e));
        hint.setPadding(dp(18),dp(10),dp(18),dp(10));
        hint.setVisibility(GONE);
        LayoutParams toast=new LayoutParams(WRAP,WRAP,Gravity.CENTER);
        toast.bottomMargin=dp(76);
        addView(hint,toast);
        spinner=new ProgressBar(activity);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(MINT));
        addView(spinner,new LayoutParams(dp(46),dp(46),Gravity.CENTER));
        center.setVisibility(INVISIBLE);
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) { beginScrub(); }
            public void onProgressChanged(SeekBar bar,int step,boolean user) {
                if (user) {
                    long pos=length*step/STEPS;
                    if (scrubbing) preview(pos);
                    else seek(pos);
                }
            }
            public void onStopTrackingTouch(SeekBar bar) {
                finishScrub(length*bar.getProgress()/STEPS,true);
            }
        });
    }

    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }

    private LinearLayout row() {
        LinearLayout layout=new LinearLayout(activity);
        layout.setGravity(Gravity.CENTER);
        return layout;
    }

    private GradientDrawable shade(GradientDrawable.Orientation direction) {
        return new GradientDrawable(direction,new int[]{0xdd000000,0x90000000,0});
    }

    private RippleDrawable pill(int color) {
        GradientDrawable fill=new GradientDrawable();
        fill.setColor(color);
        fill.setCornerRadius(dp(48));
        return new RippleDrawable(ColorStateList.valueOf(0x55ffffff),fill,null);
    }

    private TextView text(String value,int size) {
        TextView view=new TextView(activity);
        view.setText(value);
        view.setTextColor(WHITE);
        view.setTextSize(size);
        view.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        view.setSingleLine();
        view.setGravity(Gravity.CENTER);
        view.setShadowLayer(4,0,1,0x99000000);
        return view;
    }

    private ImageButton icon(int res,String description,Runnable action) {
        ImageButton button=new ImageButton(activity);
        button.setImageResource(res);
        button.setContentDescription(description);
        button.setBackground(pill(Color.TRANSPARENT));
        button.setPadding(0,0,0,0);
        button.setOnClickListener(v -> { action.run(); scheduleHide(); });
        return button;
    }

    private TextView chip(String value,String description,Runnable action) {
        TextView view=text(value,15);
        view.setContentDescription(description);
        view.setBackground(pill(0x33ffffff));
        view.setOnClickListener(v -> { action.run(); scheduleHide(); });
        return view;
    }

    private TextView jumpButton(LinearLayout row,int direction) {
        FrameLayout frame=new FrameLayout(activity);
        frame.setBackground(pill(DIM));
        frame.setOnClickListener(v -> jump(direction));
        ImageView arrow=new ImageView(activity);
        arrow.setImageResource(R.drawable.seek);
        if (direction>0) arrow.setScaleX(-1);
        frame.addView(arrow,new LayoutParams(WRAP,WRAP,Gravity.CENTER));
        TextView label=text("",13);
        frame.addView(label,new LayoutParams(WRAP,WRAP,Gravity.CENTER));
        row.addView(frame,dp(56),dp(56));
        return label;
    }

    void start(PlaybackFile source) {
        file=source;
        immersive(true);
        activity.setVolumeControlStream(AudioManager.STREAM_MUSIC);
        activity.registerReceiver(unplugged,new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        listening=true;
        vlc=new LibVLC(activity,new ArrayList<>(Arrays.asList(
                "--no-spu","--no-sub-autodetect-file","--no-video-title-show",
                "--no-osd","--text-renderer=none","--no-media-library")));
        engine=new MediaPlayer(vlc);
        engine.attachViews(screen,null,false,false);
        Media media=new Media(vlc,file.fd.getFileDescriptor());
        try {
            media.setHWDecoderEnabled(true,false);
            engine.setMedia(media);
        } finally { media.release(); }
        engine.setEventListener(this::event);
        play();
        ui.post(tick);
        ui.postDelayed(() -> { if (!ready && spinner.isShown()) feedback("Preparando el archivo…"); },3500);
    }

    private void event(MediaPlayer.Event e) {
        if (closed) return;
        switch (e.type) {
            case MediaPlayer.Event.Vout:
                video=e.getVoutCount()>0;
                scheduleHide();
                break;
            case MediaPlayer.Event.Playing:
            case MediaPlayer.Event.Paused:
                ready=true;
                playing=e.type==MediaPlayer.Event.Playing;
                ended=false;
                spinner.setVisibility(GONE);
                ((View)toggle.getParent()).setVisibility(VISIBLE);
                toggle.setImageResource(playing ? R.drawable.pause : R.drawable.play);
                toggle.setContentDescription(playing ? "Pausar" : "Reproducir");
                setKeepScreenOn(playing);
                if (playing && restartAt>=0) {
                    long pos=restartAt;
                    restartAt=-1;
                    if (pos>0) seek(pos);
                }
                if (!playing) showControls(true);
                else scheduleHide();
                break;
            case MediaPlayer.Event.EndReached:
                if (file.failed || !ready) { error.run(); return; }
                playing=false;
                ended=true;
                pending=-1;
                setKeepScreenOn(false);
                audio.abandonAudioFocusRequest(focus);
                toggle.setImageResource(R.drawable.play);
                toggle.setContentDescription("Volver a reproducir");
                locked=false;
                unlock.setVisibility(GONE);
                showControls(true);
                break;
            case MediaPlayer.Event.EncounteredError:
                error.run();
                break;
        }
    }

    private void play() {
        if (audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            feedback("Audio ocupado");
            spinner.setVisibility(GONE);
            ((View)toggle.getParent()).setVisibility(VISIBLE);
            return;
        }
        if (ended) {
            engine.stop();
            try { Os.lseek(file.fd.getFileDescriptor(),0,OsConstants.SEEK_SET); }
            catch (ErrnoException e) { error.run(); return; }
            ended=false;
            pending=-1;
        }
        engine.play();
        engine.setRate(rate);
    }

    private void pause() {
        if (!closed && engine!=null && engine.isPlaying()) engine.pause();
    }

    void togglePlay() {
        if (closed || locked) return;
        if (playing) pause();
        else play();
    }

    private final Runnable tick=new Runnable() {
        @Override public void run() {
            if (closed) return;
            if (file.failed) { error.run(); return; }
            long duration=engine.getLength();
            if (duration>0 && length!=duration) {
                length=duration;
                total.setText(time(length));
            }
            timeline.setEnabled(ready && length>0 && (ended || engine.isSeekable()));
            if (!scrubbing && controls.getVisibility()==VISIBLE) updateTime(position());
            ui.postDelayed(this,350);
        }
    };

    private static String time(long ms) {
        long s=ms/1000;
        return s>=3600 ? String.format(Locale.ROOT,"%d:%02d:%02d",s/3600,s/60%60,s%60)
                       : String.format(Locale.ROOT,"%d:%02d",s/60,s%60);
    }

    private void updateTime(long pos) {
        elapsed.setText(time(pos));
        if (length>0) timeline.setProgress((int)(pos*STEPS/length));
    }

    long duration() { return length; }

    private long position() {
        if (ended) return length;
        if (pending>=0 && SystemClock.elapsedRealtime()<pendingUntil) return pending;
        return Math.max(0,engine.getTime());
    }

    private long clamp(long pos) { return Math.max(0,Math.min(length-1,pos)); }

    private void seek(long pos) {
        if (closed || !ready || length==0) return;
        if (ended) {
            restartAt=clamp(pos);
            play();
            return;
        }
        if (!engine.isSeekable()) { feedback("Este archivo no permite saltos"); return; }
        pending=clamp(pos);
        pendingUntil=SystemClock.elapsedRealtime()+600;
        engine.setTime(pending,false);
        updateTime(pending);
        scheduleHide();
    }

    void jump(int direction) {
        if (closed || locked || !ready) return;
        feedback((direction>0 ? "+" : "−")+seconds+" s");
        seek(position()+direction*seconds*1000L);
    }

    long beginScrub() {
        scrubbing=true;
        ui.removeCallbacks(hide);
        return position();
    }

    long preview(long value) {
        long target=clamp(value);
        if (length>0) {
            updateTime(target);
            feedback(time(target)+"   /   "+time(length));
        }
        return target;
    }

    void finishScrub(long pos,boolean commit) {
        scrubbing=false;
        if (commit) seek(pos);
        scheduleHide();
    }

    void feedback(String message) {
        hint.setText(message);
        hint.setVisibility(VISIBLE);
        ui.removeCallbacks(clearHint);
        ui.postDelayed(clearHint,1000);
    }
    private void hintGone() { hint.setVisibility(GONE); }

    boolean locked() { return locked || closed; }

    void toggleControls() {
        if (closed) return;
        View current=locked ? unlock : controls;
        showControls(current.getVisibility()!=VISIBLE);
    }

    private void showControls(boolean show) {
        controls.setVisibility(show && !locked ? VISIBLE : GONE);
        unlock.setVisibility(show && locked ? VISIBLE : GONE);
        if (show) scheduleHide();
    }

    private void scheduleHide() {
        ui.removeCallbacks(hide);
        if (!closed && !scrubbing && ((playing && video) || locked) &&
                !activity.getSystemService(android.view.accessibility.AccessibilityManager.class)
                        .isTouchExplorationEnabled()) ui.postDelayed(hide,3200);
    }

    private void lockControls() {
        locked=!locked;
        showControls(true);
        if (locked) feedback("Toca el candado para desbloquear");
    }

    private void updateInterval() {
        backward.setText(String.valueOf(seconds));
        forward.setText(String.valueOf(seconds));
        ((View)backward.getParent()).setContentDescription("Retroceder "+seconds+" segundos");
        ((View)forward.getParent()).setContentDescription("Avanzar "+seconds+" segundos");
        interval.setText(seconds+" s");
        interval.setContentDescription("Salto de "+seconds+" segundos");
    }

    private void changeInterval() {
        seconds=seconds==10 ? 5 : 10;
        activity.getPreferences(Context.MODE_PRIVATE).edit().putInt("jump",seconds).apply();
        updateInterval();
        feedback("Saltos de "+seconds+" s");
    }

    private void chooseSpeed() {
        float[] rates={0.5f,0.75f,1,1.25f,1.5f,1.75f,2};
        String[] names={"0.5×","0.75×","1×","1.25×","1.5×","1.75×","2×"};
        dialog=new AlertDialog.Builder(activity).setTitle("Velocidad de reproducción")
                .setSingleChoiceItems(names,Arrays.binarySearch(rates,rate),(d,i) -> {
                    rate=rates[i];
                    engine.setRate(rate);
                    speed.setText(names[i]);
                    d.dismiss();
                }).show();
    }

    private void options() {
        List<MediaPlayer.TrackDescription> tracks=new ArrayList<>();
        List<String> labels=new ArrayList<>();
        labels.add("Guía de gestos");
        MediaPlayer.TrackDescription[] available=engine.getAudioTracks();
        if (available!=null) for (MediaPlayer.TrackDescription track:available) {
            if (track.id<0) continue;
            tracks.add(track);
            labels.add((engine.getAudioTrack()==track.id ? "✓  " : "")+"Audio: "+track.name);
        }
        dialog=new AlertDialog.Builder(activity).setItems(labels.toArray(new String[0]),(d,i) -> {
            if (i==0) {
                dialog=new AlertDialog.Builder(activity).setTitle("Gestos")
                        .setMessage("Un toque: mostrar u ocultar controles.\n\nDoble toque: retroceder a la izquierda, pausar o reproducir en el centro y avanzar a la derecha.\n\nDesliza en horizontal para buscar. En vertical, ajusta el brillo a la izquierda y el volumen a la derecha.\n\nPulsa 5 s o 10 s para cambiar el salto.")
                        .setPositiveButton("Entendido",null).show();
            } else engine.setAudioTrack(tracks.get(i-1).id);
        }).show();
    }

    private void fit() {
        cropped=!cropped;
        engine.setVideoScale(cropped ? MediaPlayer.ScaleType.SURFACE_FIT_SCREEN :
                MediaPlayer.ScaleType.SURFACE_BEST_FIT);
        feedback(cropped ? "Llenar pantalla" : "Ajustar a pantalla");
    }

    private void rotate() {
        activity.setRequestedOrientation(getWidth()>getHeight() ?
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    private void immersive(boolean enable) {
        Window window=activity.getWindow();
        if (Build.VERSION.SDK_INT>=30) {
            WindowInsetsController controller=window.getInsetsController();
            if (controller==null) return;
            if (enable) {
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.systemBars());
            } else {
                controller.show(WindowInsets.Type.systemBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_DEFAULT);
            }
        } else window.getDecorView().setSystemUiVisibility(enable ?
                SYSTEM_UI_FLAG_IMMERSIVE_STICKY|SYSTEM_UI_FLAG_FULLSCREEN|SYSTEM_UI_FLAG_HIDE_NAVIGATION : 0);
    }

    void release(Executor worker) {
        closed=true;
        ui.removeCallbacksAndMessages(null);
        if (dialog!=null) dialog.dismiss();
        if (listening) activity.unregisterReceiver(unplugged);
        audio.abandonAudioFocusRequest(focus);
        activity.setVolumeControlStream(AudioManager.USE_DEFAULT_STREAM_TYPE);
        gestures.restore();
        immersive(false);
        if (activity.getRequestedOrientation()!=orientation) activity.setRequestedOrientation(orientation);
        if (engine!=null) {
            engine.setEventListener(null);
            engine.detachViews();
        }
        // Serialize teardown before the next Vault.select or Vault.lock.
        worker.execute(() -> {
            try {
                if (engine!=null) { engine.stop(); engine.release(); }
                if (vlc!=null) vlc.release();
            } finally { file.close(); }
        });
    }
}
