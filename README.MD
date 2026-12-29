# EDS USB

Lector multimedia de solo lectura para Android 8.0 o posterior (arm64-v8a y
x86_64). El proyecto Gradle compila `reader`, una aplicación independiente con
identificador `org.eds.usb`. Esta aplicación es una obra derivada y actualizada de EDS Lite.

## Uso

1. Conecta la memoria por OTG. **Si Android ofrece formatearla, cancela.**
2. Si Android no monta la memoria, pulsa **Explorar USB por OTG**, elige la
   unidad y acepta el permiso USB. Cierra antes otras aplicaciones que usen
   la unidad. Si Android ya la montó, usa **Elegir archivo LUKS en Android**.
   Busca el contenedor, ábrelo e introduce la contraseña. Argon2 puede tardar
   varios segundos.
3. Abre una carpeta o pulsa un archivo de audio o vídeo. Puedes pausar y
   desplazarte por la pista. Usa Atrás para volver al directorio.
4. Pulsa **Bloquear contenedor** antes de retirar la memoria. Si Android la
   montó, expúlsala también desde el sistema.
   Al dejar la aplicación también se bloquea y se detiene la reproducción.

El acceso OTG directo usa USB Host y almacenamiento masivo SCSI/BOT (LUN 0,
sectores de 512 a 4096 bytes). Lee la unidad en la aplicación sin montarla
globalmente. No admite dispositivos exclusivamente UAS. Admite un sistema de
archivos directo y particiones MBR/GPT; elige la mayor partición compatible,
con un máximo de 128 candidatas. El selector alternativo de Android necesita
un descriptor con tamaño conocido y lecturas por posición.

Tanto en la USB como dentro de LUKS se leen **exFAT, FAT12/16/32 y ext2/3/4**
mediante las bibliotecas de Disk Atlas, sin root. Se espera un sistema de
archivos directo dentro de LUKS, sin tabla de particiones ni LVM. No se abre una unidad
cifrada en bruto. Se admite contraseña UTF-8, no archivos de claves.
Se probaron LUKS1/PBKDF2 y LUKS2/Argon2id con AES-XTS. El presupuesto de
Argon2 depende de la RAM disponible y tiene un máximo de 1 GiB.

## Reproductor

| Acción | Control |
| --- | --- |
| Mostrar u ocultar los controles | Un toque en el vídeo |
| Pausar o continuar | Doble toque en el centro |
| Retroceder o avanzar | Doble toque a izquierda o derecha, o botones junto a la pausa |
| Cambiar el salto | Pulsa **10 s** o **5 s**. La aplicación recuerda esta preferencia. |
| Buscar una escena | Arrastra la barra o desliza horizontalmente y suelta en el instante deseado |
| Ajustar el brillo del reproductor | Desliza verticalmente en la mitad izquierda |
| Ajustar el volumen multimedia de Android | Desliza verticalmente en la mitad derecha |
| Cambiar velocidad | Pulsa **1×** y elige entre 0.5× y 2× |
| Seleccionar pista de audio o consultar los gestos | Menú de tres puntos |

Los botones inferiores permiten bloquear los controles, ajustar o recortar
el vídeo para llenar la pantalla y girar la imagen. Para desbloquear, toca
la pantalla y pulsa el candado. El brillo vuelve a su valor anterior al salir.

El reproductor usa [LibVLC 3.7.8 de VideoLAN](https://code.videolan.org/videolan/libvlcjni)
([LGPL 2.1](reader/src/main/assets/licenses/LibVLC-LGPL-2.1.txt)) con
decodificación por hardware y por software. El rendimiento depende del
dispositivo, el códec y la velocidad de la USB. Los saltos dependen de que
el archivo permita buscar por tiempo. `ProxyFileDescriptorCallback` sirve
los bloques descifrados en memoria sin extraer el archivo ni usar un servidor
local. La app no solicita permisos de red ni acceso general al almacenamiento.

## Compilación

Linux x86_64, JDK 21, Android SDK 36, NDK 28.2.13676358, Rust estable con
Cargo en el PATH. Configura `ANDROID_HOME` y `JAVA_HOME`.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
./gradlew assembleDebug
```

APK de prueba: `reader/build/outputs/apk/debug/reader-debug.apk`. La versión
debug permite depuración mediante ADB autorizado.

Para compilar y firmar la versión de distribución, usa un almacén de claves
privado fuera del repositorio. `EDS_KEYSTORE` debe apuntar al almacén y
`EDS_PASSWORD_FILE` a un archivo protegido con la contraseña en la primera línea.

```sh
./gradlew assembleRelease
tools="$ANDROID_HOME/build-tools/36.0.0"
apk=reader/build/outputs/apk/release/reader-release.apk
"$tools/apksigner" sign --ks "$EDS_KEYSTORE" --ks-pass "file:$EDS_PASSWORD_FILE" \
    --debuggable-apk-permitted false --out "$apk" \
    reader/build/outputs/apk/release/reader-release-unsigned.apk
"$tools/apksigner" verify --verbose "$apk"
```

Conserva una copia segura del almacén y su contraseña para firmar futuras
actualizaciones. La versión 1.1 de prueba usaba una firma de depuración
distinta de la firma de distribución de la versión 1.2.

## Pruebas de lectura

Requieren `uv`, FFmpeg con libx264, libx265 y libvpx, cryptsetup, exfatprogs, dosfstools,
mtools y e2fsprogs. Usa un directorio nuevo para los datos de prueba:

```sh
export EDS_FIXTURES="$(mktemp -d)"
uv run --with cryptography --with FATtools reader/tests/fixtures.py "$EDS_FIXTURES"
cargo test --manifest-path reader/native/Cargo.toml --release -- --ignored --nocapture
```

Se generan tres contenedores con contraseña `prueba`. Los de exFAT y ext4
incluyen vídeos sintéticos H.264/MP4, HEVC/MKV, MPEG-4/AVI y VP9/WebM.
La prueba comprueba contraseña errónea, listado y lecturas no alineadas en
orden inverso frente al original. Para comprobar el reproductor, coloca
`exfat.luks` en una USB y prueba el avance, la pausa y el bloqueo.

Prueba adicional con transporte USB simulado, `sfdisk` y las imágenes anteriores:

```sh
uv run --with FATtools reader/tests/usb_images.py "$EDS_FIXTURES"
bash reader/tests/usb.sh
```

Ejercita los comandos SCSI, el puente JNI, la lectura de `media/video.luks`
en exFAT externo sin particionar, MBR y GPT, el descifrado, la comparación
completa del vídeo por bloques en orden inverso y un error de desconexión.
La negociación de permisos y los extremos USB requieren un teléfono con OTG.

## Base

Esta aplicación está basada en **EDS Lite** (`com.sovworks.eds.android`), software libre bajo la GNU General Public License v2 o posterior (GPLv2+).  
Modificado y actualizado por **Jesus-MMM**, diciembre de 2026.

## Licencia

Este programa es software libre: puede redistribuirlo y/o modificarlo
bajo los términos de la GNU General Public License publicada por la
Free Software Foundation, ya sea la versión 2 de la Licencia, o (a su
opción) cualquier versión posterior.

Este programa se distribuye con la esperanza de que sea útil, pero
**SIN NINGUNA GARANTÍA**, incluso sin la garantía implícita de
COMERCIABILIDAD o IDONEIDAD PARA UN PROPÓSITO PARTICULAR. Véase la
GNU General Public License para más detalles.

Debería haber recibido una copia de la GNU General Public License junto
con este programa. Si no es así, consulte el archivo `LICENSE` incluido
en este repositorio o escriba a la Free Software Foundation, Inc.,
51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.

Este archivo y el resto de archivos modificados llevan un aviso
prominente indicando que fueron cambiados y la fecha del cambio, según
requiere la sección 2.a de la GPLv2.




