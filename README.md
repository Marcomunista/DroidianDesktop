# Droidian Desktop

Droidian Desktop esegue Debian 13 Trixie ARM64 su Android senza richiedere root Android. Il percorso corrente usa PRoot come livello di compatibilità userspace e Lorie/Termux:X11 come backend grafico nativo Android.

## Architettura

- Base Debian 13 Trixie ARM64 scaricata dal rilascio termux/proot-distro v4.29.0 e verificata tramite SHA-256 prima dell'estrazione.
- Runtime PRoot ARM64 compilato dai sorgenti con Android NDK; binario e loader inclusi nell'APK.
- Bash avviato tramite PTY nativo.
- Mount PRoot espliciti per /dev, /proc, /sys, /dev/urandom e /mnt/shared.
- Servizio Android LinuxSessionService con notifica foreground e partial wake lock.
- Server X11 Lorie in un processo Android separato (:lorie), indipendente dal desktop environment.
- Client Android Lorie aperto soltanto dopo che il socket X11 Unix è effettivamente comparso.
- Profili desktop Debian distinti dal backend grafico: LXQt è il profilo predefinito; XFCE rimane un profilo alternativo.
- Condivisione documentale tramite Android Storage Access Framework e mount su /mnt/shared; la sincronizzazione è manuale.

## Rootfs e profili desktop

Il progetto non crea un container LXC. Mantiene un root filesystem Debian nell'area privata dell'app e lo esegue tramite PRoot. Il rootfs base è identificato dall'URL di rilascio e dal suo SHA-256, entrambi versionati in BootActivity.

I pacchetti desktop sono definiti in DesktopEnvironment.kt. Ogni profilo ha un ID e una versione; dopo un'installazione riuscita l'app crea un marker in /var/lib/droidian-desktop/profiles/. Alle successive aperture verifica marker, comando di sessione e dati XKB, evitando di eseguire apt-get ad ogni avvio. Per cambiare la composizione di un profilo occorre incrementare profileVersion.

Il manifest dei pacchetti rende ripetibile la scelta delle dipendenze, ma non garantisce ancora build bit-per-bit identiche: le versioni dei pacchetti arrivano dai repository Debian Trixie configurati nel rootfs. Per un'immagine completamente riproducibile servirà fissare anche una data di snapshot APT e produrre un artefatto rootfs versionato in CI. Il progetto non dichiara ancora di distribuire quell'immagine precompilata.

## Prima configurazione

Al primo avvio, se il rootfs Debian o il profilo desktop non sono ancora validi, il launcher mostra una procedura guidata con avanzamento del download, verifica SHA-256, estrazione e installazione dei pacchetti desktop. Il pannello log raccoglie gli eventi del provisioning e l'output della sessione APT.

Il download usa una percentuale determinata quando il server comunica la dimensione dell'archivio; l'estrazione mostra un avanzamento stimato dai byte dell'archivio consumati. Se un download o un'estrazione viene interrotto, l'archivio parziale non viene usato come rootfs valido e l'operazione può essere ripetuta.

Dagli avvii successivi, il launcher verifica rootfs ARM64, marker del profilo LXQt, comando startlxqt, window manager xfwm4 e dati XKB. Se sono tutti presenti, nasconde il pannello di installazione, salta download ed estrazione e avvia direttamente Debian.

## Backend grafico e desktop environment

Lorie fornisce il server X11 e l'integrazione con le superfici Android. LXQt o XFCE sono processi Debian avviati sopra DISPLAY=:0 con dbus-run-session. Il server non installa né seleziona un desktop environment: questa responsabilità appartiene al profilo Debian.

Il launcher attende il socket /tmp/.X11-unix/X0 prima di aprire il client Android. Se il server fallisce, il servizio scrive una diagnostica in .droidian-lorie-error-<token> dentro TMPDIR, che viene mostrata dal launcher.

## Stato e verifiche

- Il profilo LXQt è il predefinito per il display del telefono.
- XFCE è mantenuto come alternativa tecnica; non è esposta ancora una selezione nell'interfaccia utente.
- La CI compila PRoot per ARM64 e x86_64, crea l'APK, esegue test unitari e verifica l'allineamento nativo a 16 KB.
- Lo smoke test dell'emulatore Android è separato dalla build: un test di avvio riuscito non equivale a una verifica grafica sul Nothing Phone.
- Restano da verificare su Nothing Phone (3a) Lite: touch, tastiera, mouse, rotazione, durata della sessione, rendering GPU, audio e comportamento dopo la sospensione.

Il -0 di PRoot simula UID 0 soltanto nel filesystem Linux. Non concede root Android, non disabilita SELinux e non fornisce automaticamente namespace o cgroup.

## Perché non LXC (ancora)

LXC richiede funzionalità kernel e privilegi che un'app Android ordinaria non può presumere di avere: namespace, cgroup, mount e policy SELinux compatibili. Il codice attuale non implementa LXC e non deve descriversi come container privilegiato. Un eventuale backend LXC dovrà essere preceduto da una verifica non-root delle capability e delle policy effettive del dispositivo; PRoot resta il percorso supportato finché questa prova non esiste.

## Build locale

Requisiti: JDK 17, Android SDK 36, Android NDK 29.0.14206865, CMake 3.31.6, Bash, curl, tar, patch e sha256sum.

~~~bash
sdkmanager "platforms;android-36" "build-tools;36.0.0" "ndk;29.0.14206865" "cmake;3.31.6"
ANDROID_NDK_HOME="$ANDROID_HOME/ndk/29.0.14206865" ABIS="arm64-v8a x86_64" bash scripts/proot/build.sh
gradle :app:assembleDebug
gradle :app:testDebugUnitTest
~~~

L'APK è da considerare sperimentale finché la sessione desktop non è stata provata sul dispositivo reale.

## Licenze

Il progetto è GPL-3.0-or-later. Vedere LICENSE e THIRD_PARTY_NOTICES.md per PRoot, talloc e componenti di terze parti.
