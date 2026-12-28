# Droidian Desktop

Droidian Desktop esegue Debian ARM64 su Android senza richiedere root Android. L'obiettivo del progetto è offrire un'esperienza Linux utilizzabile sia sul display del telefono sia su un monitor esterno, mantenendo Android come sistema principale.

## Architettura attuale

- Debian Bookworm ARM64 installata nell'area privata dell'app, con verifica SHA-256 dell'archivio iniziale.
- PRoot ARM64 compilato dai sorgenti upstream con Android NDK; binario e loader inclusi nell'APK.
- Bash avviato tramite PTY nativo.
- LinuxSessionService con notifica foreground e partial wake lock per mantenere la sessione attiva mentre l'interfaccia è in background.
- Server X11 nativo basato sull'integrazione Termux:X11/Lorie incorporata nel progetto, avviato in un processo Android separato (:lorie).
- Avvio automatico da BootActivity: verifica/preparazione Debian, avvio della sessione PRoot, avvio del server X11 e lancio del client desktop.
- Preparazione di XFCE e dei componenti necessari dentro Debian.
- Condivisione documentale tramite Android Storage Access Framework e mount/bind in Debian su /mnt/shared; la sincronizzazione attuale è manuale.
- Diagnostica EGL/OpenGL e dei nodi grafici Android per raccogliere informazioni reali sul dispositivo.

## Stato dell'integrazione desktop

Il percorso di avvio automatico usa il server X11 nativo Lorie, non il vecchio percorso VNC/noVNC. Le classi VNC rimaste nel progetto sono legacy e non costituiscono il percorso principale di avvio.

L'integrazione Lorie è incorporata come libreria Android e include il processo server separato. La compilazione dell'APK deve comunque essere verificata dalla CI: l'ultimo run disponibile prima delle modifiche falliva durante il merge del manifest perché l'attributo android:exported di com.termux.x11.MainActivity era in conflitto con il manifest della libreria. La correzione è applicata nel branch di lavoro.

## Obiettivi e verifiche ancora necessari

- Verificare installazione pulita, avvio e stabilità su Nothing Phone (3a) Lite con Android 16.
- Verificare input touch, tastiera fisica, mouse, rotazione e ricreazione dell'Activity senza interrompere Debian.
- Verificare l'uscita su monitor esterno: rilevamento del display, risoluzione, densità e comportamento quando il monitor viene collegato o scollegato.
- Integrare una vera modalità desktop esterna. Il supporto di Android a display secondari dipende dal dispositivo, dalla versione del sistema e dal collegamento; il mirroring non equivale a un display esteso.
- Verificare la condivisione file e migliorare la sincronizzazione.
- Misurare il renderer EGL effettivo e le prestazioni. La presenza di PRoot e di X11 non implica automaticamente accelerazione GPU; mantenere un fallback software.
- Verificare audio, USB e altre periferiche, che dipendono dalle API Android e dalle possibilità di accesso non-root.
- Gestire in modo affidabile ripresa, arresto esplicito e riavvio del servizio Linux.

Il root simulato da PRoot (-0) non concede privilegi root ad Android e non permette di aggirare SELinux o le autorizzazioni del sistema.

## Build locale

Requisiti: JDK 17, Android SDK 36, Android NDK 29.0.14206865, CMake 3.31.6, Bash, curl, tar, patch, sha256sum.

```bash
sdkmanager "platforms;android-36" "build-tools;36.0.0" "ndk;29.0.14206865" "cmake;3.31.6"
ANDROID_NDK_HOME="$ANDROID_HOME/ndk/29.0.14206865" ABIS=arm64-v8a bash scripts/proot/build.sh
gradle :app:assembleDebug
```

La CI compila le librerie native e l'APK ed esegue test automatici. Un APK non va considerato pronto per l'uso quotidiano finché build, test e prova sul dispositivo reale non sono riusciti.

## Licenze

Il progetto è GPL-3.0-or-later. Vedere LICENSE e THIRD_PARTY_NOTICES.md per PRoot, talloc e codice di terze parti.
