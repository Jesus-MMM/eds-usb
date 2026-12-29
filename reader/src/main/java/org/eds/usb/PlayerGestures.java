package org.eds.usb;

import android.app.Activity;
import android.media.AudioManager;
import android.provider.Settings;
import android.view.*;

/** Choose one gesture axis and side per touch, then use the initial value as the baseline. */
final class PlayerGestures extends GestureDetector.SimpleOnGestureListener implements View.OnTouchListener {
    private enum Mode { NONE, TIME, BRIGHTNESS, VOLUME }
    private final Activity activity;
    private final PlayerView player;
    private final GestureDetector detector;
    private final View touchSurface;
    private final AudioManager audio;
    private final float originalBrightness;
    private final int threshold;
    private Mode mode = Mode.NONE;
    private float x,y,level;
    private long position, target;
    private boolean doubleTap;

    PlayerGestures(Activity activity, PlayerView player, View touchSurface) {
        this.activity=activity;
        this.player=player;
        this.touchSurface=touchSurface;
        detector=new GestureDetector(activity,this);
        detector.setIsLongpressEnabled(false);
        audio=activity.getSystemService(AudioManager.class);
        originalBrightness=activity.getWindow().getAttributes().screenBrightness;
        threshold=ViewConfiguration.get(activity).getScaledTouchSlop();
    }

    @Override public boolean onDown(MotionEvent event) { return true; }

    @Override public boolean onSingleTapConfirmed(MotionEvent e) {
        touchSurface.performClick();
        return true;
    }

    @Override public boolean onDoubleTap(MotionEvent e) {
        doubleTap=true;
        if (player.locked()) return true;
        float side=e.getX()/player.getWidth();
        if (side<0.36f) player.jump(-1);
        else if (side>0.64f) player.jump(1);
        else player.togglePlay();
        return true;
    }

    @Override public boolean onTouch(View v,MotionEvent event) {
        int action=event.getActionMasked();
        if (action==MotionEvent.ACTION_DOWN) {
            mode=Mode.NONE;
            doubleTap=false;
            x=event.getX();
            y=event.getY();
        }
        detector.onTouchEvent(event);
        if (player.locked() || doubleTap) return true;
        if (action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
            if (mode==Mode.TIME) player.finishScrub(target,action==MotionEvent.ACTION_UP);
            mode=Mode.NONE;
        } else if (action==MotionEvent.ACTION_MOVE && event.getPointerCount()==1) {
            float dx=event.getX()-x, dy=y-event.getY();
            if (mode==Mode.NONE) {
                if (Math.max(Math.abs(dx),Math.abs(dy))<threshold) return true;
                if (Math.abs(dx)>Math.abs(dy)) {
                    mode=Mode.TIME;
                    position=player.beginScrub();
                } else if (x<v.getWidth()/2f) {
                    mode=Mode.BRIGHTNESS;
                    level=activity.getWindow().getAttributes().screenBrightness;
                    if (level<0) level=Settings.System.getInt(activity.getContentResolver(),
                            Settings.System.SCREEN_BRIGHTNESS,128)/255f;
                } else {
                    mode=Mode.VOLUME;
                    level=(float)audio.getStreamVolume(AudioManager.STREAM_MUSIC)/
                            Math.max(1,audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                }
            }
            float value=Math.max(0,Math.min(1,level+dy/(v.getHeight()*0.72f)));
            switch (mode) {
                case TIME:
                    long range=Math.min(120000,Math.max(10000,player.duration()/3));
                    target=player.preview(position+Math.round(dx/v.getWidth()*range));
                    break;
                case BRIGHTNESS:
                    brightness(Math.max(0.01f,value));
                    player.feedback("Brillo   "+Math.max(1,Math.round(value*100))+" %");
                    break;
                case VOLUME:
                    int stream=AudioManager.STREAM_MUSIC;
                    int max=audio.getStreamMaxVolume(stream);
                    int index=Math.round(value*max);
                    try {
                        if (index!=audio.getStreamVolume(stream)) audio.setStreamVolume(stream,index,0);
                        player.feedback("Volumen   "+Math.round(100f*audio.getStreamVolume(stream)/Math.max(1,max))+" %");
                    } catch (SecurityException denied) {
                        player.feedback("Volumen limitado por Android");
                    }
                    break;
                default: break;
            }
        }
        return true;
    }

    private void brightness(float value) {
        Window window=activity.getWindow();
        WindowManager.LayoutParams params=window.getAttributes();
        params.screenBrightness=value;
        window.setAttributes(params);
    }

    void restore() { brightness(originalBrightness); }
}
