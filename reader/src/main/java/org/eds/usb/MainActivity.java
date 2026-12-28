package org.eds.usb;

import android.app.*;
import android.content.*;
import android.hardware.usb.*;
import android.graphics.drawable.GradientDrawable;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import org.json.JSONArray;
import java.io.IOException;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    private static final int MINT = 0xff71e5c3, INK = 0xff0c171e, MUTED = 0xffb7cbd1;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayDeque<Entry> path = new ArrayDeque<>();
    private LinearLayout panel;
    private long session;
    private int generation;
    private MediaPlayer player;
    private boolean busy;
    private Uri document;
    private static final String PERMISSION = "org.eds.usb.GRANT";
    private UsbDevice selected;
    private UsbDrive drive;
    private boolean outer;
    private long container;
    private AlertDialog prompt;

    private final BroadcastReceiver usbEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (selected==null) return;
            UsbManager usb = getSystemService(UsbManager.class);
            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())) {
                UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (selected.equals(device)) { lock(); toast("Memoria USB desconectada."); }
            } else if (PERMISSION.equals(intent.getAction()) && !busy && drive==null) {
                // The immutable PendingIntent carries no untrusted device extras.
                if (usb.hasPermission(selected)) connect(usb,selected);
                else { selected=null; toast("Permiso USB denegado."); }
            }
        }
    };

    private static final class Entry {
        final long id;
        final String name;
        final boolean folder;
        Entry(long id, String name, boolean folder) {
            this.id = id;
            this.name = name;
            this.folder = folder;
        }
        @Override public String toString() { return (folder ? "▸   " : "▶   ") + name; }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        IntentFilter events = new IntentFilter(PERMISSION);
        events.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        registerReceiver(usbEvents,events,RECEIVER_NOT_EXPORTED);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(INK);
        panel.setOnApplyWindowInsetsListener((v, i) -> {
            int p = dp(18);
            v.setPadding(p+i.getSystemWindowInsetLeft(), dp(12)+i.getSystemWindowInsetTop(),
                    p+i.getSystemWindowInsetRight(), dp(12)+i.getSystemWindowInsetBottom());
            return i;
        });
        setContentView(panel);
        if (Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, this::back);
        home();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private TextView label(String text, int size, int color) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setPadding(0,dp(6),0,dp(8));
        panel.addView(v);
        return v;
    }

    private Button button(String text, Runnable click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(INK);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(MINT);
        shape.setCornerRadius(dp(14));
        b.setBackground(shape);
        b.setOnClickListener(v -> click.run());
        panel.addView(b, -1, dp(48));
        return b;
    }

    private void home() {
        busy = false;
        document = null;
        panel.removeAllViews();
        panel.setGravity(Gravity.CENTER_VERTICAL);
        label("EDS   /   USB", 15, MINT);
        label("Abrir contenedor", 29, 0xffffffff);
        label("Si Android no reconoce el formato de la memoria, ábrela directamente por OTG.", 16, MUTED);
        button("Explorar USB por OTG", this::pickDrive);
        label("Para archivos visibles en Android:", 14, MUTED);
        button("Elegir archivo LUKS en Android", () -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true), 1));
        label("Solo lectura   ·   Sin copias locales", 14, MINT);
    }

    private void pickDrive() {
        UsbManager usb = getSystemService(UsbManager.class);
        List<UsbDevice> devices = new ArrayList<>();
        if (usb!=null) for (UsbDevice device:usb.getDeviceList().values())
            if (AndroidUsb.storage(device)!=null) devices.add(device);
        if (devices.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("No se detectó una memoria USB")
                .setMessage("Conecta la memoria con un adaptador OTG. Se requiere almacenamiento masivo USB SCSI/BOT. Si Android propone formatearla, cancela esa opción.")
                .setPositiveButton("Reintentar",(d,w) -> pickDrive()).setNegativeButton("Cerrar",null).show();
            return;
        }
        String[] names = new String[devices.size()];
        for (int i=0;i<devices.size();i++) {
            UsbDevice dev=devices.get(i);
            names[i]=(dev.getProductName()==null ? "USB" : dev.getProductName())+" · "+dev.getDeviceId();
        }
        new AlertDialog.Builder(this).setTitle("Elige una USB sin montar")
            .setItems(names,(dialog,index) -> {
                UsbDevice dev=devices.get(index);
                new AlertDialog.Builder(this).setTitle("Acceso directo de solo lectura")
                    .setMessage("Usa esta opción solo si Android no ha montado la unidad. Cierra otras apps que la estén usando. Si Android ofrece formatearla, cancela.")
                    .setPositiveButton("Abrir USB",(d,w) -> {
                        selected=dev;
                        if (usb.hasPermission(dev)) connect(usb,dev);
                        else usb.requestPermission(dev,PendingIntent.getBroadcast(this,dev.getDeviceId(),
                            new Intent(PERMISSION).setPackage(getPackageName()),
                            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT));
                    }).setNegativeButton("Cancelar",null).show();
            }).show();
    }

    private void connect(UsbManager usb, UsbDevice device) {
        int token = loading("Leyendo particiones USB…");
        worker.execute(() -> {
            UsbDrive opened = null;
            try {
                opened = new UsbDrive(new AndroidUsb(usb,device));
                long handle = Vault.mountUsb(opened,opened.size,opened.sector);
                UsbDrive mounted=opened;
                runOnUiThread(() -> {
                    if (token!=generation) { Vault.lock(handle); mounted.close(); return; }
                    drive=mounted;
                    outer=true;
                    session=handle;
                    path.push(new Entry(0,"USB · Elige el contenedor LUKS",true));
                    browse();
                });
            } catch (Exception e) {
                if (opened!=null) opened.close();
                runOnUiThread(() -> {
                    if (token!=generation) return;
                    lock();
                    new AlertDialog.Builder(this).setTitle("No se pudo abrir la USB")
                        .setMessage(e.getMessage()).setPositiveButton("Cerrar",null).show();
                });
            }
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request,result,data);
        if (request == 1 && result == RESULT_OK && data != null && data.getData() != null) {
            document = data.getData();
            password();
        }
    }

    private void password() {
        EditText input = new EditText(this);
        input.setHint("Contraseña");
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        prompt = new AlertDialog.Builder(this).setTitle("Desbloquear LUKS").setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Desbloquear", (d, w) -> {
                ByteBuffer bytes = StandardCharsets.UTF_8.encode(CharBuffer.wrap(input.getText()));
                byte[] secret = new byte[bytes.remaining()];
                bytes.get(secret);
                Arrays.fill(bytes.array(), (byte)0);
                open(document, secret);
            }).setOnDismissListener(d -> input.getText().clear()).show();
    }

    private int loading(String message) {
        busy = true;
        panel.removeAllViews();
        panel.setGravity(Gravity.CENTER);
        panel.addView(new ProgressBar(this));
        label(message, 18, MUTED);
        return ++generation;
    }

    private void open(Uri uri, byte[] secret) {
        int token = loading("Desbloqueando…");
        long usbSession = outer ? session : 0;
        long node = container;
        ActivityManager.MemoryInfo mem = new ActivityManager.MemoryInfo();
        getSystemService(ActivityManager.class).getMemoryInfo(mem);
        int budget = (int)Math.min(1048576, Math.max(0, mem.availMem - mem.threshold) / 1536);
        worker.execute(() -> {
            long handle = 0;
            try (ParcelFileDescriptor fd = usbSession==0 ? getContentResolver().openFileDescriptor(uri,"r") : null) {
                if (usbSession!=0) handle = Vault.unlockUsb(usbSession,node,secret,budget);
                else if (fd!=null) handle = Vault.unlock(fd.getFd(),secret,budget);
                else throw new IOException("Archivo no disponible.");
                if (usbSession!=0) Vault.lock(usbSession);
            } catch (Exception e) {
                if (handle != 0) Vault.lock(handle);
                runOnUiThread(() -> {
                    if (token != generation) return;
                    if (usbSession!=0) browse();
                    else home();
                    document = uri;
                    prompt = new AlertDialog.Builder(this).setTitle("No se pudo abrir")
                        .setMessage(e.getMessage()).setNegativeButton("Cerrar",null)
                        .setPositiveButton("Reintentar",(d,w) -> password()).show();
                });
                return;
            } finally { Arrays.fill(secret,(byte)0); }
            long opened = handle;
            runOnUiThread(() -> {
                if (token != generation) { Vault.lock(opened); return; }
                session = opened;
                outer=false;
                path.clear();
                path.push(new Entry(0,"Contenido",true));
                browse();
            });
        });
    }

    private void browse() {
        Entry dir = path.element();
        long id = session;
        int token = loading("Leyendo carpeta…");
        worker.execute(() -> {
            try {
                JSONArray rows = new JSONArray(Vault.list(id,dir.id));
                List<Entry> items = new ArrayList<>();
                for (int i=0;i<rows.length();i++) {
                    JSONArray row = rows.getJSONArray(i);
                    items.add(new Entry(row.getLong(0),row.getString(1),row.getBoolean(2)));
                }
                runOnUiThread(() -> {
                    if (token != generation) return;
                    busy = false;
                    panel.removeAllViews();
                    panel.setGravity(Gravity.TOP);
                    TextView title = label(path.size()>1 ? "‹   "+dir.name : dir.name,22,MINT);
                    title.setMaxLines(2);
                    if (path.size()>1) title.setOnClickListener(v -> back());
                    if (items.isEmpty()) label("Carpeta vacía",16,MUTED);
                    ListView list = new ListView(this);
                    list.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_list_item_1,items));
                    list.setOnItemClickListener((v,row,index,key) -> {
                        Entry item = items.get(index);
                        if (item.folder) { path.push(item); browse(); }
                        else if (outer) { container=item.id; password(); }
                        else play(item);
                    });
                    panel.addView(list,new LinearLayout.LayoutParams(-1,0,1));
                    button(outer ? "Cerrar USB" : "Bloquear contenedor",this::lock);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (token == generation) { lock(); toast("No se pudo leer la carpeta. Comprueba la USB."); }
                });
            }
        });
    }

    private void toast(String text) { Toast.makeText(this,text,Toast.LENGTH_LONG).show(); }

    private void play(Entry file) {
        int token = loading("Abriendo archivo…");
        long id = session;
        worker.execute(() -> {
            try {
                MediaDataSource source = Vault.source(id,file.id);
                runOnUiThread(() -> {
                    if (token != generation) { try { source.close(); } catch (IOException ignored) {} return; }
                    showPlayer(file.name,source);
                });
            } catch (IOException e) {
                runOnUiThread(() -> { if (token == generation) playbackError(); });
            }
        });
    }

    private void showPlayer(String name, MediaDataSource source) {
        busy = false;
        panel.removeAllViews();
        TextView title = label("‹   "+name,16,MINT);
        title.setMaxLines(1);
        title.setOnClickListener(v -> back());
        FrameLayout frame = new FrameLayout(this);
        SurfaceView surface = new SurfaceView(this);
        frame.addView(surface,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        panel.addView(frame,new LinearLayout.LayoutParams(-1,0,1));
        TextView clock = label("Preparando…",14,MUTED);
        SeekBar bar = new SeekBar(this);
        panel.addView(bar,-1,dp(42));
        MediaPlayer p = player = new MediaPlayer();
        Button toggle = button("Pausa", () -> {});
        toggle.setEnabled(false);
        toggle.setOnClickListener(v -> {
            if (p.isPlaying()) { p.pause(); toggle.setText("Reproducir"); }
            else { p.start(); toggle.setText("Pausa"); }
        });
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar v,int value,boolean user) {}
            public void onStartTrackingTouch(SeekBar v) {}
            public void onStopTrackingTouch(SeekBar v) {
                if (toggle.isEnabled()) p.seekTo(v.getProgress(),MediaPlayer.SEEK_CLOSEST_SYNC);
            }
        });
        frame.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (toggle.isEnabled() && player==p) fit(frame,surface,p.getVideoWidth(),p.getVideoHeight());
        });
        p.setOnVideoSizeChangedListener((mp,w,h) -> fit(frame,surface,w,h));
        p.setOnErrorListener((mp,a,b) -> { if (player==mp) playbackError(); return true; });
        p.setOnCompletionListener(mp -> {
            bar.setProgress(bar.getMax());
            toggle.setText("Reproducir");
        });
        p.setOnPreparedListener(mp -> {
            if (player != mp) return;
            toggle.setEnabled(true);
            bar.setMax(Math.max(0,mp.getDuration()));
            mp.start();
            bar.post(new Runnable() {
                public void run() {
                    if (player != mp) return;
                    if (!bar.isPressed() && mp.isPlaying()) bar.setProgress(mp.getCurrentPosition());
                    String value = time(bar.getProgress())+"  /  "+time(bar.getMax());
                    if (!value.contentEquals(clock.getText())) clock.setText(value);
                    bar.postDelayed(this,400);
                }
            });
        });
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            boolean started;
            public void surfaceCreated(SurfaceHolder h) {
                if (player != p) return;
                p.setDisplay(h);
                if (started) return;
                started = true;
                try {
                    p.setScreenOnWhilePlaying(true);
                    p.setDataSource(source);
                    p.prepareAsync();
                } catch (Exception e) { playbackError(); }
            }
            public void surfaceChanged(SurfaceHolder h,int f,int w,int height) {}
            public void surfaceDestroyed(SurfaceHolder h) { if (player==p) p.setDisplay(null); }
        });
    }

    private static String time(int ms) {
        return String.format(Locale.ROOT,"%d:%02d",ms/60000,ms/1000%60);
    }

    private void fit(FrameLayout frame, SurfaceView surface, int width, int height) {
        if (width<=0 || height<=0 || frame.getHeight()==0 || frame.getWidth()==0) return;
        double scale = Math.min((double)frame.getWidth()/width, (double)frame.getHeight()/height);
        surface.setLayoutParams(new FrameLayout.LayoutParams((int)(scale*width),
                (int)(scale*height),Gravity.CENTER));
    }

    private void playbackError() {
        toast("No se pudo reproducir. Comprueba la USB y el formato multimedia.");
        release();
        browse();
    }

    private void release() {
        MediaPlayer old = player;
        player = null;
        if (old != null) old.release();
    }

    private void lock() {
        generation++;
        if (prompt!=null) { prompt.dismiss(); prompt=null; }
        release();
        long id = session;
        session = 0;
        UsbDrive device=drive;
        selected=null;
        drive=null;
        outer=false;
        if (id != 0) worker.execute(() -> {
            Vault.lock(id);
            if (device!=null) device.close();
        });
        path.clear();
        home();
    }

    private void back() {
        if (player != null) { release(); browse(); }
        else if (busy) lock();
        else if (path.size()>1) { path.pop(); browse(); }
        else if (session!=0) lock();
        else finish();
    }

    // Only used on legacy Android. API 33+ uses OnBackInvokedDispatcher in onCreate.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { back(); }
    @Override protected void onStop() {
        if (busy || session != 0) lock();
        super.onStop();
    }
    @Override protected void onDestroy() {
        unregisterReceiver(usbEvents);
        generation++;
        worker.shutdown();
        super.onDestroy();
    }
}
